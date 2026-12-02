import React from 'react';import {render,screen} from '@testing-library/react';
import Panel from './DeviceDownloadRequestsPanel';import client from '../../lib/api/client';
jest.mock('../../lib/api/client',()=>({get:jest.fn()}));
afterEach(()=>jest.clearAllMocks());
test('Release page shows real Android status separately without duplicate approval controls',async()=>{
 client.get.mockResolvedValue({data:{taskId:'task',releaseId:'r2',artifact:{status:'NOT_PUBLISHED'},items:[]}});
 render(<Panel taskId="task" release={{releaseId:'r2',status:'published'}}/>);
 await screen.findByText(/Not Published — prepare/);expect(screen.getByText('Android Artifact Status')).toBeInTheDocument();expect(screen.getByText('Python Release remains published.')).toBeInTheDocument();
 for(const text of ['Device Model Access','Refresh model access','No Model Access Request submitted','Approve Device Access'])expect(screen.queryByText(text)).not.toBeInTheDocument();
 expect(screen.getByText('Technical Details')).toBeInTheDocument();
});
