import React from 'react';import {render,screen,fireEvent,waitFor} from '@testing-library/react';import '@testing-library/jest-dom';
import TaskReleasePanel from './TaskReleasePanel';import client from '../../lib/api/client';
import {listTaskReleases,publishTaskRelease,withdrawTaskRelease} from '../../lib/api/taskReleases';
jest.mock('../../lib/api/client',()=>({get:jest.fn(),post:jest.fn()}));
jest.mock('../../lib/api/taskReleases',()=>({listTaskReleases:jest.fn(),publishTaskRelease:jest.fn(),withdrawTaskRelease:jest.fn()}));
jest.mock('./IndependentSnapshotReview',()=>()=>null);
const task={taskId:'task',visibility:'public',registryStatus:'published'};
beforeEach(()=>jest.clearAllMocks());
test('Android unavailable cannot alter Published Python card or Withdraw contract',async()=>{
 listTaskReleases.mockResolvedValue({data:{items:[{releaseId:'R1',revision:1,status:'published',files:[{}],bundleSha256:'abcdef'}]}});client.get.mockRejectedValue({response:{data:{code:'DEVICE_REGISTRY_UNAVAILABLE'}}});withdrawTaskRelease.mockResolvedValue({});
 render(<TaskReleasePanel task={task}/>);await screen.findByText(/DEVICE_REGISTRY_UNAVAILABLE/);expect(screen.getByRole('button',{name:'Withdraw'})).toBeEnabled();expect(screen.getByText('Revision 1')).toBeInTheDocument();
 fireEvent.click(screen.getByRole('button',{name:'Withdraw'}));await waitFor(()=>expect(withdrawTaskRelease).toHaveBeenCalledWith({taskId:'task',releaseId:'R1'}));expect(client.post).not.toHaveBeenCalled();
});
test('Python Ready Release publishes without any Android prerequisites',async()=>{
 listTaskReleases.mockResolvedValue({data:{items:[{releaseId:'R2',revision:2,status:'ready',files:[]}]}});publishTaskRelease.mockResolvedValue({});render(<TaskReleasePanel task={task}/>);const publish=await screen.findByRole('button',{name:'Owner Publish'});fireEvent.click(publish);await waitFor(()=>expect(publishTaskRelease).toHaveBeenCalledWith({taskId:'task',releaseId:'R2',makePublic:false}));expect(client.get).not.toHaveBeenCalled();
});
