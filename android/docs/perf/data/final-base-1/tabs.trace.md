trace window: 5368 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      38.1     0.47     1.80
traversal                                                79      16.7     0.21     1.23
draw-VRI[MainActivity]                                   79      16.2     0.20     1.22
input                                                    81      15.5     0.19     0.37
VRI[MainActivity]                                        81      15.4     0.19     0.36
Record View#draw()                                       79      12.6     0.16     1.13
AndroidOwner:draw                                        78      11.1     0.14     1.12
AndroidOwner:onTouch                                     98      10.8     0.11     0.40
animation                                                78       5.4     0.07     0.19
postAndWait                                              79       3.0     0.04     0.08
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.02
AndroidOwner:measureAndLayout                            16       0.9     0.06     0.09
deliverInputEvent src=0x# eventTimeNano=# id=0xff97a      1       0.5     0.53     0.53
ViewPostImeInputStage id=0xff97a5fa                       1       0.5     0.48     0.48
deliverInputEvent src=0x# eventTimeNano=# id=0xc#         2       0.4     0.19     0.23
Choreographer#onVsync                                    81       0.4     0.00     0.01
ViewPostImeInputStage id=0xc#                             2       0.3     0.17     0.22
deliverInputEvent src=0x# eventTimeNano=# id=0xfd9fb      1       0.3     0.34     0.34
ViewPostImeInputStage id=0xfd9fb6a4                       1       0.3     0.32     0.32
deliverInputEvent src=0x# eventTimeNano=# id=0xc7cf#      1       0.3     0.31     0.31
deliverInputEvent src=0x# eventTimeNano=# id=0xecc90      1       0.3     0.28     0.28
ViewPostImeInputStage id=0xc7cf#                          1       0.3     0.28     0.28
deliverInputEvent src=0x# eventTimeNano=# id=0xefebe      1       0.3     0.28     0.28
deliverInputEvent src=0x# eventTimeNano=# id=0xc#cc       1       0.3     0.27     0.27
ViewPostImeInputStage id=0xecc90ad0                       1       0.3     0.26     0.26
deliverInputEvent src=0x# eventTimeNano=# id=0xc36ca      1       0.3     0.26     0.26
deliverInputEvent src=0x# eventTimeNano=# id=0xefd#a      1       0.3     0.26     0.26
Compose:onPositionedCallbacks                            16       0.3     0.02     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xe1add      1       0.2     0.25     0.25
ViewPostImeInputStage id=0xefebeb24                       1       0.2     0.25     0.25
ViewPostImeInputStage id=0xc#cc                           1       0.2     0.24     0.24
deliverInputEvent src=0x# eventTimeNano=# id=0xfcd84      1       0.2     0.24     0.24
deliverInputEvent src=0x# eventTimeNano=# id=0xe5fb#      1       0.2     0.24     0.24
ViewPostImeInputStage id=0xefd#a                          1       0.2     0.23     0.23
ViewPostImeInputStage id=0xc36ca01e                       1       0.2     0.23     0.23
ViewPostImeInputStage id=0xe1add5dc                       1       0.2     0.23     0.23
ViewPostImeInputStage id=0xfcd84c9b                       1       0.2     0.23     0.23
deliverInputEvent src=0x# eventTimeNano=# id=0xf#af       1       0.2     0.22     0.22
ViewPostImeInputStage id=0xe5fb#                          1       0.2     0.21     0.21
ViewPostImeInputStage id=0xf#af                           1       0.2     0.20     0.20

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               79     482.0     6.10    27.71
Drawing  0.00  0.00 #.00 #.00                            78     476.0     6.10    27.63
eglSwapBuffersWithDamageKHR                              78     427.8     5.49    26.92
egl::Surface::swapWithDamage                             78     427.4     5.48    26.91
WindowSurfaceVk::swapImpl                                78     427.1     5.48    26.91
WindowSurfaceVk::present                                 78     426.9     5.47    26.90
QueuePresentKHR                                          78     423.3     5.43    26.80
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    284      18.0     0.06     0.56
flush commands                                           78      17.1     0.22     0.53
~GraphicBuffer                                           78      16.4     0.21     0.43
freeBuffer                                               78      16.3     0.21     0.43
flush layers                                             64      13.7     0.21     0.72
queueBuffer                                             156       9.6     0.06     0.15
PathStencilCoverOp                                      284       6.1     0.02     0.09
Renderer::flushRenderPassCommands                       284       5.1     0.02     0.08
RenderPassCommandBufferHelper::flushToPrimary           284       4.7     0.02     0.08
ContextVk::flushAndSubmitCommands                       284       4.6     0.02     0.10
drawLayer [AndroidEdgeEffectOverscrollEffect] #.0 x      64       4.4     0.07     0.10
SecondaryCommandBuffer::executeCommands                 426       4.1     0.01     0.07
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    284       3.9     0.01     0.05
FillRectOp                                             1022       3.8     0.00     0.07
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          78       3.6     0.05     0.08
acquireNextBufferLocked - VRI[MainActivity]#0(f:0,a:     78       3.1     0.04     0.07
DrawAtlasPathOp                                         628       2.2     0.00     0.49
AtlasTextOp                                             612       2.1     0.00     0.02
CircularRRectOp                                         982       2.0     0.00     0.01
syncFrameState                                           79       1.6     0.02     0.05
prepareTree                                              79       1.4     0.02     0.05
GetPhysicalDeviceSurfaceCapabilitiesKHR                 234       1.4     0.01     0.01
CircleOp                                                526       1.2     0.00     0.23
importBuffer                                             78       1.2     0.02     0.02
GetPhysicalDeviceSurfaceCapabilities2KHR                234       1.2     0.00     0.01
CommandQueue::submitCommands                            284       1.1     0.00     0.02
Acquire Swap Image Before Swap                           78       1.1     0.01     0.12
query                                                  1802       1.0     0.00     0.00
Renderer::flushOutsideRPCommands                        142       1.0     0.01     0.06
AcquireNextImageKHR                                      78       1.0     0.01     0.11
Clear                                                   284       0.9     0.00     0.03
FramebufferVk::clear                                    364       0.9     0.00     0.03
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     78       0.8     0.01     0.11
